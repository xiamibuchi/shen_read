@file:Suppress("MagicNumber")

package io.shenread.feature.reader

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.book.BookId
import io.shenread.sync.work.BookDownloadTask
import io.shenread.sync.work.DownloadState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class BookSearchDownloadsTest {
    private val book = BookId("online-search-book")

    @Test fun taskSelectionPrefersThisBooksActiveTaskOverPausedHistoryAndOtherBooks() {
        val paused = task(DownloadState.PAUSED, started = 100)
        val running = task(DownloadState.RUNNING, started = 10)
        val other = task(DownloadState.RUNNING, started = 200).copy(bookUrl = "another-book")
        val failed = task(DownloadState.FAILED, started = 300)
        assertThat(searchDownloadTask(listOf(other, paused, failed, running), book)).isEqualTo(running)
        val waiting = task(DownloadState.WAITING, started = 50)
        assertThat(searchDownloadTask(listOf(other, paused, waiting), book)).isEqualTo(waiting)
        assertThat(searchDownloadTask(listOf(other, paused, failed), book)).isEqualTo(paused)
        assertThat(searchDownloadTask(listOf(other, failed), book)).isNull()
    }

    @Test fun keepAttachesToSharedTaskAndCancelUsesItsActualIdOnce() = runTest {
        val shared = task(DownloadState.RUNNING)
        val queue = FakeQueue(book, listOf(shared)).apply { next = shared }
        val states = mutableListOf<BookSearchDownloadState>()
        var finished = 0
        val session = BookSearchDownloadSession(backgroundScope, book, queue, states::add) { finished++ }
        session.start()
        session.start()
        runCurrent()
        assertThat(queue.enqueued).isEqualTo(1)
        assertThat(states.last().running).isTrue()
        session.cancel()
        session.cancel()
        runCurrent()
        assertThat(queue.cancelled).containsExactly(shared.id)
        assertThat(states.last().running).isFalse()
        assertThat(states.last().message).contains("已停止")
        assertThat(finished).isEqualTo(1)
    }

    @Test fun pausedTaskIsExplicitlyResumedAndOldTerminalIdIsIgnored() = runTest {
        val paused = task(DownloadState.PAUSED)
        val resumed = task(DownloadState.RUNNING, started = 20)
        val queue = FakeQueue(book, listOf(paused)).apply { next = resumed }
        val states = mutableListOf<BookSearchDownloadState>()
        var finished = 0
        BookSearchDownloadSession(backgroundScope, book, queue, states::add) { finished++ }.start()
        runCurrent()
        assertThat(queue.resumed).containsExactly(paused.id)
        assertThat(queue.enqueued).isEqualTo(0)
        assertThat(states.last().running).isTrue()
        queue.tasks.value = listOf(paused.copy(state = DownloadState.CANCELLED), resumed)
        runCurrent()
        assertThat(finished).isEqualTo(0)
        queue.tasks.value = listOf(resumed.copy(state = DownloadState.COMPLETED, completed = 5))
        runCurrent()
        assertThat(states.last().completed).isEqualTo(5)
        assertThat(finished).isEqualTo(1)
    }

    @Test fun partialFailureReportsCountsRefreshesCachedSearchAndCanRetry() = runTest {
        val running = task(DownloadState.RUNNING)
        val queue = FakeQueue(book).apply { next = running }
        val states = mutableListOf<BookSearchDownloadState>()
        var finished = 0
        val session = BookSearchDownloadSession(backgroundScope, book, queue, states::add) { finished++ }
        session.start()
        runCurrent()
        queue.tasks.value = listOf(running.copy(state = DownloadState.FAILED, completed = 3, failed = 2))
        runCurrent()
        assertThat(states.last().completed).isEqualTo(3)
        assertThat(states.last().total).isEqualTo(5)
        assertThat(states.last().failed).isEqualTo(2)
        assertThat(states.last().message).contains("部分章节下载失败")
        assertThat(finished).isEqualTo(1)
        queue.next = task(DownloadState.RUNNING, started = 30)
        session.start()
        runCurrent()
        assertThat(queue.enqueued).isEqualTo(2)
        assertThat(states.last().running).isTrue()
        assertThat(finished).isEqualTo(1)
    }

    @Test fun cancellationBeforeEnqueueReceiptStillCancelsTheAcceptedTask() = runTest {
        val queue = FakeQueue(book).apply { gate = CompletableDeferred() }
        var finished = 0
        val session = BookSearchDownloadSession(backgroundScope, book, queue, {}) { finished++ }
        session.start()
        runCurrent()
        session.cancel()
        runCurrent()
        assertThat(queue.cancelled).isEmpty()
        queue.gate!!.complete(Unit)
        runCurrent()
        assertThat(queue.cancelled).containsExactly(queue.next.id)
        assertThat(finished).isEqualTo(1)
    }

    @Test fun closingObservationDoesNotCancelGlobalDownload() = runTest {
        val queue = FakeQueue(book)
        var finished = 0
        BookSearchDownloadSession(backgroundScope, book, queue, {}) { finished++ }.start()
        runCurrent()
        backgroundScope.cancel()
        runCurrent()
        assertThat(queue.cancelled).isEmpty()
        assertThat(queue.tasks.value.single().state).isEqualTo(DownloadState.RUNNING)
        assertThat(finished).isEqualTo(0)
    }

    private fun task(state: DownloadState, started: Long = 1) = BookDownloadTask(
        UUID.randomUUID(),
        book.value,
        state,
        0,
        5,
        0,
        8,
        started,
    )

    private class FakeQueue(private val book: BookId, initial: List<BookDownloadTask> = emptyList()) :
        SearchDownloadQueue {
        override val tasks = MutableStateFlow(initial)
        var next = BookDownloadTask(UUID.randomUUID(), book.value, DownloadState.RUNNING, 0, 5, 0, 8, 1)
        var enqueued = 0
        var gate: CompletableDeferred<Unit>? = null
        val resumed = mutableListOf<UUID>()
        val cancelled = mutableListOf<UUID>()

        override suspend fun enqueue(bookId: BookId): UUID {
            check(book == bookId)
            enqueued++
            gate?.await()
            tasks.value = listOf(next)
            return next.id
        }

        override suspend fun resume(id: UUID, bookId: BookId): UUID {
            check(book == bookId)
            resumed += id
            tasks.value = listOf(next)
            return next.id
        }

        override suspend fun cancel(id: UUID) {
            cancelled += id
            tasks.value = tasks.value.map { if (it.id == id) it.copy(state = DownloadState.CANCELLED) else it }
        }
    }
}
