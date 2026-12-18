package io.shenread.sync.work

import androidx.work.Data
import androidx.work.WorkInfo
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.shenread.core.datastore.StoppedDownload
import org.junit.Test
import java.util.UUID

class BookDownloadQueueTest {
    private val id = UUID.randomUUID()
    private fun info(state: WorkInfo.State, started: Long = 1L, workId: UUID = id, failed: Int = 0): WorkInfo {
        val data = mockk<Data> {
            every { getInt(any(), any()) } returns 0
            every { getInt(DownloadBookWorker.KEY_TOTAL, 0) } returns 10
            every { getInt(DownloadBookWorker.KEY_COMPLETED, 0) } returns 4
            every { getInt(DownloadBookWorker.KEY_FAILED, 0) } returns failed
        }
        return mockk {
            every { id } returns workId
            every { this@mockk.state } returns state
            every { tags } returns setOf("shelf-book:book", "shelf-start:$started", "download-concurrency:3")
            every { progress } returns data
            every { runAttemptCount } returns 0
            every { outputData } returns data
        }
    }

    private fun snapshot(paused: Boolean = true) = StoppedDownload(id.toString(), paused, 4, 10, 1, "book", 3, 1)

    @Test fun `paused tasks retain progress after WorkManager clears it`() {
        val tasks = bookDownloadTasks(listOf(info(WorkInfo.State.CANCELLED)), mapOf(id.toString() to snapshot()))
        assertThat(tasks.single().state).isEqualTo(DownloadState.PAUSED)
        assertThat(tasks.single().completed).isEqualTo(4)
        assertThat(tasks.single().failed).isEqualTo(1)
        assertThat(tasks.single().concurrency).isEqualTo(3)
    }

    @Test fun `paused tasks survive WorkManager pruning`() {
        val task = bookDownloadTasks(emptyList(), mapOf(id.toString() to snapshot())).single()
        assertThat(task.state).isEqualTo(DownloadState.PAUSED)
        assertThat(task.bookUrl).isEqualTo("book")
        assertThat(task.canCancel).isTrue()
    }

    @Test fun `a resumed task replaces the paused task instead of duplicating it`() {
        val newer = info(WorkInfo.State.ENQUEUED, started = 2, workId = UUID.randomUUID())
        val tasks = bookDownloadTasks(listOf(info(WorkInfo.State.CANCELLED), newer), mapOf(id.toString() to snapshot()))
        assertThat(tasks).hasSize(1)
        assertThat(tasks.single().id).isEqualTo(newer.id)
        assertThat(tasks.single().state).isEqualTo(DownloadState.WAITING)
    }

    @Test fun `cancelled paused task cannot return after pruning`() {
        assertThat(bookDownloadTasks(emptyList(), mapOf(id.toString() to snapshot(false)))).isEmpty()
        val task = bookDownloadTasks(
            listOf(info(WorkInfo.State.CANCELLED)),
            mapOf(id.toString() to snapshot(false)),
        ).single()
        assertThat(task.state).isEqualTo(DownloadState.CANCELLED)
        assertThat(task.canCancel).isFalse()
    }

    @Test fun `partial chapter failures remain retryable`() {
        val task = bookDownloadTasks(listOf(info(WorkInfo.State.SUCCEEDED, failed = 2)), emptyMap()).single()
        assertThat(task.state).isEqualTo(DownloadState.FAILED)
        assertThat(task.failed).isEqualTo(2)
        assertThat(task.canCancel).isFalse()
    }

    @Test fun `finished task wins a race with pause intent`() {
        val task = bookDownloadTasks(
            listOf(info(WorkInfo.State.SUCCEEDED)),
            mapOf(id.toString() to snapshot()),
        ).single()
        assertThat(task.state).isEqualTo(DownloadState.COMPLETED)
    }
}
