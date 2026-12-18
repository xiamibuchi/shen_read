package io.shenread.core.data.repository

import com.google.gson.Gson
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.contracts.repository.DownloadSubscriptions
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.SubscriptionEntity
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ReadingSource
import io.shenread.core.model.source.DownloadSubscription
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomDownloadSubscriptions @Inject constructor(
    private val database: ShenReadDatabase,
    private val books: BookRepository,
    private val chapters: ChapterRepository,
    @IoDispatcher private val io: CoroutineDispatcher,
) : DownloadSubscriptions {
    private val dao get() = database.subscriptionDao()
    private val gson = Gson()
    override fun observe() = dao.observe(KIND).map { rows ->
        rows.map {
            gson.fromJson(it.payload, DownloadSubscription::class.java).copy(
                enabled = it.enabled,
                wifiOnly = it.wifiOnly,
                checkedAt = it.checkedAt,
                error = it.error,
            )
        }
    }
    override suspend fun follow(bookId: String, includeExisting: Boolean) = withContext(io) {
        val id = BookId(bookId)
        val book = requireNotNull(books.getBook(id)) { "图书已不存在" }
        require(!book.isLocal) { "本地图书不需要追更下载" }
        val known = if (includeExisting) {
            emptySet()
        } else {
            chapters.syncChapters(id)
            chapters.observeChapters(id).first().filterNot { it.isVolume }.map { it.url ?: it.title }.toSet()
        }
        save(
            DownloadSubscription(
                bookId,
                book.name,
                ReadingSource.key(book.origin, book.sourceBookUrl.ifBlank { book.id.value }),
                known,
            ),
        )
    }
    override suspend fun save(subscription: DownloadSubscription) = withContext(io) {
        dao.save(
            SubscriptionEntity(
                subscription.bookId,
                KIND,
                gson.toJson(subscription),
                subscription.enabled,
                subscription.wifiOnly,
                subscription.checkedAt,
                subscription.error,
            ),
        )
    }
    override suspend fun remove(bookId: String) = withContext(io) { dao.remove(bookId, KIND) }
    companion object {
        const val KIND = "download"
    }
}
