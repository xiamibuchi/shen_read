package io.shenread.core.domain.usecase

import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import io.shenread.core.model.source.SearchHit
import javax.inject.Inject

/**
 * 把搜索结果加入书架。
 *
 * `Book.origin` 取 **书源的 URL**，不是书源名字 —— 之后取目录与正文时
 * 靠它找回 `BookSource` 的规则，填错会导致「书在书架上但打不开」。
 */
class AddSearchHitToShelfUseCase @Inject constructor(
    private val bookRepository: BookRepository,
    private val sources: io.shenread.core.contracts.repository.BookSourceRepository,
    private val addBook: AddBookToShelfUseCase? = null,
) {

    suspend operator fun invoke(hit: SearchHit, placeOnShelf: Boolean = true, interactive: Boolean = true): BookId {
        val itemType = hit.result.type
        val existing = bookRepository.getBook(BookId(hit.result.bookUrl))
            ?: if (itemType != null) bookRepository.findBySource(hit.sourceUrl, hit.result.bookUrl) else null
        if (existing != null) {
            val updated = if (itemType != null && existing.type != itemType && existing.origin == hit.sourceUrl &&
                existing.sourceBookUrl.ifBlank { existing.id.value } == hit.result.bookUrl
            ) {
                bookRepository.updateSourceType(existing.id, hit.sourceUrl, hit.result.bookUrl, itemType)
                existing.copy(type = itemType)
            } else {
                existing
            }
            if (placeOnShelf) {
                if (addBook != null) return addBook(updated, interactive)
                bookRepository.restoreToShelf(existing.id)
            }
            return existing.id
        }
        val book = Book(
            type = itemType ?: hit.result.effectiveType(sources.getSource(hit.sourceUrl)?.type ?: hit.sourceType),
            id = BookId(hit.result.bookUrl),
            name = hit.result.name,
            author = hit.result.author,
            origin = hit.sourceUrl,
            coverUrl = hit.result.coverUrl,
            intro = hit.result.intro,
            groupId = 0,
            totalChapterCount = 0,
            lastReadChapterTitle = null,
            lastReadAt = null,
            updatedAt = System.currentTimeMillis(),
        )
        if (placeOnShelf && addBook != null) return addBook(book, interactive)
        // The repository also recognizes the current source URL after a source change and returns its stable ID.
        val id = bookRepository.saveForReading(book)
        if (id != book.id) {
            hit.result.type?.let { bookRepository.updateSourceType(id, hit.sourceUrl, hit.result.bookUrl, it) }
        }
        if (placeOnShelf) bookRepository.restoreToShelf(id)
        return id
    }
}
