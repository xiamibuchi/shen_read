package io.shenread.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import io.mockk.*
import io.shenread.core.contracts.repository.CacheMaintenance
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.contracts.repository.ChapterResourceRepository
import io.shenread.core.model.book.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test

class DownloadBookUseCaseTest {
    private val book = BookId("test-book")
    private val chapters = mockk<ChapterRepository>()
    private val resources = mockk<ChapterResourceRepository>()
    private val maintenance = object : CacheMaintenance {
        override suspend fun <T> exclusive(block: suspend () -> T): T = block()
    }
    private val download = DownloadBookUseCase(chapters, resources, maintenance)

    @Test fun `follow selection only downloads newly identified chapters after indices change`() = runTest {
        val old = BookChapter(book, 0, "旧章", url = "https://test/old")
        val added = BookChapter(book, 4, "新章", url = "https://test/new")
        val body = ChapterBody.Images(listOf("https://test/new.jpg"))
        every { chapters.observeChapters(book) } returns flowOf(listOf(old, added))
        coEvery { chapters.getContentForDownload(book, 4) } returns ChapterContent(added, "", body = body)
        coEvery { resources.cache(book, body) } returns Unit
        val progress = mutableListOf<DownloadBookUseCase.Progress>()
        assertThat(download(book, chapterKeys = setOf("https://test/new"), onProgress = progress::add)).isEqualTo(0)
        assertThat(progress.single()).isEqualTo(DownloadBookUseCase.Progress(1, 1, 0))
        coVerify(exactly = 0) { chapters.getContentForDownload(book, 0) }
        coVerify(exactly = 1) { resources.cache(book, body) }
    }

    @Test fun `a chapter is only complete after its images are downloaded and volumes are skipped`() = runTest {
        val volume = BookChapter(book, 0, "卷一", isVolume = true)
        val first = BookChapter(book, 1, "第一话")
        val second = BookChapter(book, 2, "第二话")
        val body = ChapterBody.Images(listOf("https://test/page.jpg"))
        every { chapters.observeChapters(book) } returns flowOf(listOf(volume, first, second))
        coEvery { chapters.getContentForDownload(book, 1) } returns ChapterContent(first, "", body = body)
        coEvery { chapters.getContentForDownload(book, 2) } returns ChapterContent(second, "", body = body)
        var attempts = 0
        coEvery { resources.cache(book, body) } coAnswers {
            attempts++
            if (attempts == 2) throw java.io.IOException("image download failed")
        }
        val progress = mutableListOf<DownloadBookUseCase.Progress>()
        assertThat(download(book, concurrency = 1, onProgress = progress::add)).isEqualTo(1)
        assertThat(progress.map { it.completed }).containsExactly(1, 2).inOrder()
        assertThat(progress.last()).isEqualTo(DownloadBookUseCase.Progress(2, 2, 1))
        coVerify(exactly = 0) { chapters.getContent(book, 0) }
    }

    @Test fun `cancellation while downloading an image propagates without reporting completion`() = runTest {
        val chapter = BookChapter(book, 0, "第一话")
        val body = ChapterBody.Images(listOf("https://test/page.jpg"))
        every { chapters.observeChapters(book) } returns flowOf(listOf(chapter))
        coEvery { chapters.getContentForDownload(book, 0) } returns ChapterContent(chapter, "", body = body)
        coEvery { resources.cache(book, body) } throws CancellationException("cancelled")
        val progress = mutableListOf<DownloadBookUseCase.Progress>()
        try {
            download(book, onProgress = progress::add)
            org.junit.Assert.fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertThat(progress).isEmpty()
        }
    }
}
