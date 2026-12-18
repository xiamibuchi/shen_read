package io.shenread.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import io.mockk.*
import io.shenread.core.contracts.repository.CacheMaintenance
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.contracts.repository.ChapterResourceRepository
import io.shenread.core.contracts.source.TransientNetworkException
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterContent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadRetryTest {
    private val book = BookId("retry")
    private val chapter = BookChapter(book, 0, "正文")
    private val chapters = mockk<ChapterRepository> {
        every { observeChapters(book) } returns flowOf(listOf(chapter))
    }
    private val resources = mockk<ChapterResourceRepository>(relaxed = true)
    private val gate = object : CacheMaintenance {
        override suspend fun <T> exclusive(block: suspend () -> T): T = block()
    }
    private val download = DownloadBookUseCase(chapters, resources, gate)

    @Test fun `temporary failures back off then succeed with a single completion`() = runTest {
        var calls = 0
        coEvery { chapters.getContentForDownload(book, 0) } coAnswers {
            calls++
            if (calls < 3) throw TransientNetworkException("timeout")
            ChapterContent(chapter, "已恢复")
        }
        val progress = mutableListOf<DownloadBookUseCase.Progress>()
        assertThat(download(book, onProgress = progress::add)).isEqualTo(0)
        assertThat(calls).isEqualTo(3)
        assertThat(testScheduler.currentTime).isAtLeast(3000)
        assertThat(testScheduler.currentTime).isLessThan(3500)
        assertThat(progress).containsExactly(DownloadBookUseCase.Progress(1, 1, 0))
    }

    @Test fun `permanent outage ends after four attempts instead of looping`() = runTest {
        coEvery { chapters.getContentForDownload(book, 0) } throws TransientNetworkException("offline")
        assertThat(download(book)).isEqualTo(1)
        coVerify(exactly = 4) { chapters.getContentForDownload(book, 0) }
        assertThat(testScheduler.currentTime).isAtLeast(7000)
        assertThat(testScheduler.currentTime).isLessThan(8000)
    }

    @Test fun `null rule errors and local IO failures are not retried`() = runTest {
        coEvery { chapters.getContentForDownload(book, 0) } returns null
        assertThat(download(book)).isEqualTo(1)
        coEvery { chapters.getContentForDownload(book, 0) } throws IllegalStateException("rule")
        assertThat(download(book)).isEqualTo(1)
        coEvery { chapters.getContentForDownload(book, 0) } throws java.io.IOException("disk full")
        assertThat(download(book)).isEqualTo(1)
        coVerify(exactly = 3) { chapters.getContentForDownload(book, 0) }
        assertThat(testScheduler.currentTime).isEqualTo(0)
    }

    @Test fun `cancelling a backoff immediately stops further network attempts`() = runTest {
        coEvery { chapters.getContentForDownload(book, 0) } throws TransientNetworkException("timeout")
        val progress = mutableListOf<DownloadBookUseCase.Progress>()
        val job = launch { download(book, onProgress = progress::add) }
        runCurrent()
        job.cancelAndJoin()
        coVerify(exactly = 1) { chapters.getContentForDownload(book, 0) }
        assertThat(progress).isEmpty()
        assertThat(testScheduler.currentTime).isEqualTo(0)
    }

    @Test fun `transient image failure retries the chapter without early completion`() = runTest {
        val content = ChapterContent(chapter, "正文")
        coEvery { chapters.getContentForDownload(book, 0) } returns content
        var calls = 0
        coEvery { resources.cache(book, any()) } coAnswers {
            if (calls++ == 0) throw TransientNetworkException("image reset")
        }
        assertThat(download(book)).isEqualTo(0)
        coVerify(exactly = 2) { resources.cache(book, content.body) }
    }

    @Test fun `server cooldown is honored and a very long cooldown stops automatic retries`() {
        assertThat(DownloadRetryPolicy.nextDelayMillis(0, retryAfterMillis = 10_000)).isEqualTo(10_000)
        assertThat(DownloadRetryPolicy.nextDelayMillis(0, retryAfterMillis = 60_000)).isNull()
        assertThat(
            (0..3).map {
                DownloadRetryPolicy.nextDelayMillis(it)
            },
        ).containsExactly(1000L, 2000L, 4000L, null).inOrder()
        assertThat(DownloadRetryPolicy.nextDelayMillis(100)).isNull()
    }
}
