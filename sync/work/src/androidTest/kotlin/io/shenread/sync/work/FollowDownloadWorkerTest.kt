package io.shenread.sync.work

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import io.shenread.core.contracts.repository.CacheMaintenance
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.contracts.repository.ChapterResourceRepository
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.datastore.DownloadSettingsStore
import io.shenread.core.datastore.DownloadTaskStore
import io.shenread.core.domain.usecase.DownloadBookUseCase
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.book.ChapterContent
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FollowDownloadWorkerTest {
    @Test fun persistedSelectionLimitsWorkerToNewChapters() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        try {
            val book = BookId("follow-test-${java.util.UUID.randomUUID()}")
            val fetched = mutableListOf<Int>()
            val cached = mutableListOf<ChapterBody>()
            val chapters = object : ChapterRepository {
                override fun observeChapters(bookId: BookId) = flowOf(
                    listOf(
                        BookChapter(book, 0, "旧章", url = "https://test/old"),
                        BookChapter(book, 1, "新章", url = "https://test/new"),
                    ),
                )
                override suspend fun getContent(bookId: BookId, chapterIndex: Int): ChapterContent {
                    fetched += chapterIndex
                    return ChapterContent(BookChapter(book, chapterIndex, "章节"), "新正文")
                }
                override suspend fun cacheChapters(bookId: BookId, chapters: List<BookChapter>) = Unit
                override suspend fun syncChapters(bookId: BookId) = 2
                override suspend fun cacheContent(bookId: BookId, chapterIndex: Int, text: String) = Unit
                override suspend fun clearChapters(bookId: BookId) = Unit
            }
            val resources = object : ChapterResourceRepository {
                override suspend fun cache(bookId: BookId, body: ChapterBody) {
                    cached += body
                }
            }
            val maintenance = object : CacheMaintenance {
                override suspend fun <T> exclusive(block: suspend () -> T): T = block()
            }
            val factory = object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters,
                ) = DownloadBookWorker(
                    appContext,
                    workerParameters,
                    DownloadBookUseCase(chapters, resources, maintenance),
                    DownloadSettingsStore(context),
                    DownloadTaskStore(database.downloadTaskDao()),
                    FollowDownloadScopes(context),
                    io.shenread.core.data.download.DownloadExecutionLimiter(),
                )
            }
            val worker = TestListenableWorkerBuilder<DownloadBookWorker>(context)
                .setWorkerFactory(factory)
                .setInputData(workDataOf(DownloadBookWorker.KEY_BOOK_URL to book.value))
                .build()
            val keys = (0 until LARGE_SELECTION).map { "https://test/unused/$it" }.toSet() + "https://test/new"
            FollowDownloadScopes(context).save(worker.id, FollowDownloadScopes.Scope(keys, true))
            val restored = FollowDownloadScopes(context).read(worker.id)!!
            assertEquals(keys, restored.chapterKeys)
            assertTrue(restored.wifiOnly)
            val outcome = worker.doWork()
            assertTrue(outcome is ListenableWorker.Result.Success)
            assertEquals(listOf(1), fetched)
            assertEquals(1, cached.size)
            val output = (outcome as ListenableWorker.Result.Success).outputData
            assertEquals(1, output.getInt(DownloadBookWorker.KEY_TOTAL, -1))
        } finally {
            database.close()
        }
    }
    private companion object {
        const val LARGE_SELECTION = 1500
    }
}
