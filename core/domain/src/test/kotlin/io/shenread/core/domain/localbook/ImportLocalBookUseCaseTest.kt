package io.shenread.core.domain.localbook

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.model.book.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ImportLocalBookUseCaseTest {
    private val repository = mockk<LocalPublicationRepository>(relaxed = true)
    private val pages = LocalPublicationPreview.Pages("comic", "漫画.cbz", 3, listOf("1.jpg", "2.jpg"))

    @Test fun batchReportsFailureAndContinuesThenRetriesOnlyTheFailedFile() = runTest {
        coEvery { repository.prepare("bad", any()) } throws IllegalStateException("无效文件")
        coEvery { repository.prepare("good", any()) } returns pages
        coEvery { repository.commit(pages, null, any()) } returns LocalPublicationResult(BookId("1"), "漫画", 3, "页")
        val useCase = ImportLocalBookUseCase(repository, backgroundScope)
        useCase.startBatch(listOf(LocalImportItem("bad", "坏文件"), LocalImportItem("good", "漫画")), 0)
        runCurrent()
        assertEquals(
            listOf(LocalImportOutcome.FAILED, LocalImportOutcome.IMPORTED),
            useCase.batch.value?.rows?.map { it.outcome },
        )
        assertEquals("无效文件", useCase.batch.value?.rows?.first()?.message)
        val recovered = pages.copy(token = "recovered")
        coEvery { repository.prepare("bad", any()) } returns recovered
        coEvery { repository.commit(recovered, null, any()) } returns LocalPublicationResult(BookId("2"), "另一部", 3, "页")
        useCase.retryBatchFailures()
        runCurrent()
        assertEquals(
            listOf(LocalImportOutcome.IMPORTED, LocalImportOutcome.IMPORTED),
            useCase.batch.value?.rows?.map {
                it.outcome
            },
        )
        coVerify(exactly = 1) { repository.prepare("good", any()) }
    }

    @Test fun batchStopLetsTheCurrentFileFinishAndCancelsTheRest() = runTest {
        val release = CompletableDeferred<Unit>()
        coEvery { repository.prepare("first", any()) } returns pages
        coEvery { repository.commit(pages, null, any()) } coAnswers {
            release.await()
            LocalPublicationResult(BookId("1"), "漫画", 3, "页")
        }
        val useCase = ImportLocalBookUseCase(repository, backgroundScope)
        useCase.startBatch(listOf(LocalImportItem("first", "漫画"), LocalImportItem("next", "第二部")), 0)
        runCurrent()
        useCase.stopBatch()
        release.complete(Unit)
        runCurrent()
        assertEquals(
            listOf(LocalImportOutcome.IMPORTED, LocalImportOutcome.CANCELLED),
            useCase.batch.value?.rows?.map { it.outcome },
        )
        assertEquals(false, useCase.batch.value?.running)
        coVerify(exactly = 0) { repository.prepare("next", any()) }
    }

    @Test fun multipleImportsContinueAfterRetry() = runTest {
        val second = pages.copy(token = "second")
        coEvery { repository.prepare("first", any()) } returns pages
        coEvery { repository.prepare("second", any()) } returns second
        coEvery { repository.commit(pages, null, any()) } throws IllegalStateException("空间不足")
        coEvery { repository.commit(second, null, any()) } returns LocalPublicationResult(BookId("2"), "第二本", 3, "页")
        val useCase = ImportLocalBookUseCase(repository, backgroundScope)
        useCase.start(listOf("first", "second"))
        runCurrent()
        coVerify(exactly = 0) { repository.prepare("second", any()) }
        coEvery { repository.commit(pages, null, any()) } returns LocalPublicationResult(BookId("1"), "第一本", 3, "页")
        useCase.confirm()
        runCurrent()
        coVerify(exactly = 1) { repository.commit(second, null, any()) }
        assertEquals("已导入《第二本》共 3 页", useCase.state.value.status)
    }

    @Test fun comicCommitUsesGenericContractAndNeverOffersEncoding() = runTest {
        coEvery { repository.prepare(any(), any()) } returns pages
        coEvery { repository.commit(pages, null, any()) } returns LocalPublicationResult(BookId("book"), "漫画", 3, "页")
        val useCase = ImportLocalBookUseCase(repository, backgroundScope)
        useCase.start("uri")
        runCurrent()
        assertNull(useCase.state.value.preview)
        useCase.selectEncoding("GBK")
        coVerify(exactly = 0) { repository.preview(any(), any()) }
        coVerify(exactly = 1) { repository.commit(pages, null, any()) }
        assertNull(useCase.state.value.preview)
        assertEquals("已导入《漫画》共 3 页", useCase.state.value.status)
    }

    @Test fun cancelWaitsForCommitBeforeDiscardingSessionAndCannotOverwriteNewImport() = runTest {
        val release = CompletableDeferred<Unit>()
        coEvery { repository.prepare("old", any()) } returns pages
        val next = pages.copy(token = "new")
        coEvery { repository.prepare("new", any()) } returns next
        coEvery { repository.commit(next, null, any()) } returns LocalPublicationResult(BookId("new"), "新漫画", 3, "页")
        coEvery { repository.commit(pages, null, any()) } coAnswers {
            withContext(NonCancellable) { release.await() }
            LocalPublicationResult(BookId("book"), "旧漫画", 3, "页")
        }
        val useCase = ImportLocalBookUseCase(repository, backgroundScope)
        useCase.start("old")
        runCurrent()
        useCase.cancel()
        useCase.start("new")
        runCurrent()
        coVerify(exactly = 0) { repository.discard(pages) }
        release.complete(Unit)
        runCurrent()
        assertNull(useCase.state.value.preview)
        assertEquals("已导入《新漫画》共 3 页", useCase.state.value.status)
        coVerify(exactly = 1) { repository.commit(next, null, any()) }
        coVerify(exactly = 1) { repository.discard(pages) }
    }

    @Test fun failureKeepsPreviewForRetryAndCancelDiscardsIt() = runTest {
        coEvery { repository.prepare(any(), any()) } returns pages
        coEvery { repository.commit(any(), any(), any()) } throws IllegalStateException("空间不足")
        val useCase = ImportLocalBookUseCase(repository, backgroundScope)
        useCase.start("uri")
        runCurrent()
        assertEquals(pages, useCase.state.value.preview)
        assertEquals("导入失败：空间不足", useCase.state.value.error)
        assertFalse(useCase.state.value.busy)
        useCase.cancel()
        runCurrent()
        coVerify { repository.discard(pages) }
    }

    @Test fun cancelDuringPreparationDiscardsLateResultWithoutCommitting() = runTest {
        val release = CompletableDeferred<Unit>()
        coEvery { repository.prepare(any(), any()) } coAnswers {
            withContext(NonCancellable) { release.await() }
            pages
        }
        val useCase = ImportLocalBookUseCase(repository, backgroundScope)
        useCase.start("uri")
        runCurrent()
        useCase.cancel()
        release.complete(Unit)
        runCurrent()
        coVerify(exactly = 0) { repository.commit(any(), any(), any()) }
        coVerify(exactly = 1) { repository.discard(pages) }
        assertEquals(LocalImportState(), useCase.state.value)
    }

    @Test fun failedAutomaticImportCanBeRetriedWithoutPreparingAgain() = runTest {
        coEvery { repository.prepare(any(), any()) } returns pages
        coEvery { repository.commit(any(), any(), any()) } throws IllegalStateException("空间不足")
        val useCase = ImportLocalBookUseCase(repository, backgroundScope)
        useCase.start("uri")
        runCurrent()
        coEvery { repository.commit(pages, null, any()) } returns LocalPublicationResult(BookId("book"), "漫画", 3, "页")
        useCase.confirm()
        runCurrent()
        coVerify(exactly = 1) { repository.prepare(any(), any()) }
        assertNull(useCase.state.value.error)
        assertNull(useCase.state.value.preview)
        assertEquals("已导入《漫画》共 3 页", useCase.state.value.status)
    }

    @Test fun textAutomaticallyImportsWithDetectedEncodingWithoutAnotherDialog() = runTest {
        val text = LocalPublicationPreview.Text(TxtPreview("txt", "中文.txt", "GB18030", "自动识别的正文"))
        coEvery { repository.prepare(any(), any()) } returns text
        coEvery { repository.commit(text, null, any()) } returns LocalPublicationResult(BookId("txt"), "中文", 2, "章")
        val useCase = ImportLocalBookUseCase(repository, backgroundScope)
        useCase.start("uri")
        runCurrent()
        coVerify(exactly = 1) { repository.commit(text, null, any()) }
        assertNull(useCase.state.value.preview)
        assertNull(useCase.state.value.error)
        assertFalse(useCase.state.value.busy)
    }
}
