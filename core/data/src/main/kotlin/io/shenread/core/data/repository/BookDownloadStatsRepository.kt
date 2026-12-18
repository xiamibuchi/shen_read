package io.shenread.core.data.repository

import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.database.dao.ChapterDao
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class BookDownloadStats(val chapters: Int, val cachedChapters: Int, val cachedBytes: Long)

/** Local cache payload size, including persistent manga images; never fetch chapters to measure them. */
class BookDownloadStatsRepository @Inject constructor(
    private val chapters: ChapterDao,
    private val images: OfflineImageFiles,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    suspend fun snapshot(bookId: BookId): BookDownloadStats = withContext(ioDispatcher) {
        val storage = chapters.downloadStorage(bookId.value)
        BookDownloadStats(storage.chapters, storage.cachedChapters, storage.bytes + images.size(bookId))
    }

    fun observe(bookUrls: List<String>) = flow {
        while (currentCoroutineContext().isActive) {
            emit(bookUrls.distinct().associateWith { snapshot(BookId(it)) })
            if (bookUrls.isEmpty()) break
            delay(1000)
        }
    }.distinctUntilChanged().flowOn(ioDispatcher)
}
