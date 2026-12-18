package io.shenread.core.data.repository

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.shenread.core.database.BookChangeTopic
import io.shenread.core.database.BookChanges
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.dao.BookDao
import io.shenread.core.database.dao.ChapterDao
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ReadingObservationTest {
    @Test fun `unrelated book table invalidations do not propagate unchanged reading book`() = runTest {
        val id = BookId("reading")
        val entity = BookEntity(id.value, "书", "作者", "source", null, null, 0, 1, null, null, 0)
        var current: BookEntity? = entity
        val signals = MutableSharedFlow<Unit>(replay = 1)
        signals.emit(Unit)
        val changes = mockk<BookChanges> { every { observe(id.value, BookChangeTopic.BOOK) } returns signals }
        val dao = mockk<BookDao> { coEvery { getByUrl(id.value) } coAnswers { current } }
        val database = mockk<ShenReadDatabase> { every { bookChanges } returns changes }
        val repository = OfflineFirstBookRepository(
            dao,
            StandardTestDispatcher(testScheduler),
            database,
            mockk(),
            mockk(),
        )
        repository.observeBook(id).test {
            assertThat(awaitItem()?.name).isEqualTo("书")
            repeat(10) {
                signals.emit(Unit)
                runCurrent()
            }
            expectNoEvents()
            current = entity.copy(name = "当前书修改")
            signals.emit(Unit)
            assertThat(awaitItem()?.name).isEqualTo("当前书修改")
            current = null
            signals.emit(Unit)
            assertThat(awaitItem()).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun `unrelated chapter table invalidations do not propagate unchanged reading toc`() = runTest {
        val id = BookId("reading")
        val first = BookChapterEntity(id.value, 0, "第一章")
        var current = listOf(first)
        val signals = MutableSharedFlow<Unit>(replay = 1)
        signals.emit(Unit)
        val changes = mockk<BookChanges> { every { observe(id.value, BookChangeTopic.CHAPTERS) } returns signals }
        val dao = mockk<ChapterDao> { coEvery { getChapters(id.value) } coAnswers { current } }
        val repository = OfflineFirstChapterRepository(
            dao,
            mockk(),
            mockk(),
            mockk(),
            StandardTestDispatcher(testScheduler),
            mockk(),
            mockk(),
            changes = changes,
        )
        repository.observeChapters(id).test {
            assertThat(awaitItem()).hasSize(1)
            repeat(10) {
                signals.emit(Unit)
                runCurrent()
            }
            expectNoEvents()
            current = listOf(first, first.copy(chapterIndex = 1, title = "第二章"))
            signals.emit(Unit)
            assertThat(awaitItem()).hasSize(2)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
